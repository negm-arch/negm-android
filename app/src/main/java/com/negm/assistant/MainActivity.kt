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
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.content.FileProvider
import java.io.File
import java.util.Calendar
import java.util.Locale

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    private val GOLD = Color.rgb(212, 175, 55)
    private val GOLD2 = Color.rgb(246, 224, 156)
    private val GOLD_DIM = Color.rgb(90, 75, 35)
    private val BG = Color.rgb(8, 8, 10)
    private val BG_TOP = Color.rgb(18, 18, 22)
    private val CARD = Color.rgb(22, 22, 27)
    private val CARD_SOFT = Color.rgb(28, 28, 34)
    private val MUTED = Color.rgb(176, 170, 158)
    private val GREEN = Color.rgb(88, 214, 141)

    private lateinit var content: FrameLayout
    private lateinit var navRow: LinearLayout
    private var tts: TextToSpeech? = null
    private var recognizer: SpeechRecognizer? = null
    private var callStatus: TextView? = null
    private var chatBox: LinearLayout? = null
    private var chatScroll: ScrollView? = null
    private var statusView: TextView? = null
    private var micLabel: TextView? = null
    private var navActive = 0
    // True while the system voice-input screen is open: onPause must not
    // resume the background service then, or the two fight over the mic.
    private var suppressResumeOnce = false

    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { refreshStatus(); uiHandler.postDelayed(this, 1200) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        tts = TextToSpeech(this, this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(BG_TOP, BG, BG))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(header())

        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.rgb(16, 16, 19), Color.rgb(12, 12, 15)))
            setPadding(dp(8), dp(8), dp(8), dp(12))
        }
        root.addView(navRow)
        setContentView(root)

        buildNav(0); showHome()
        uiHandler.post(ticker)
    }

    override fun onResume() {
        super.onResume()
        // The app is in front: free the microphone for the in-app mic button.
        WakeWordService.setPaused(true)
    }

    override fun onPause() {
        super.onPause()
        if (suppressResumeOnce) {
            suppressResumeOnce = false
            return
        }
        // Only resume if the user actually turned background listening on
        // (and did not stop it): leaving the app must not revive a stopped
        // service.
        val running = getSharedPreferences("negm", MODE_PRIVATE)
            .getBoolean("wake_running", false)
        if (running) WakeWordService.setPaused(false)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("ar", "EG")) ?: TextToSpeech.LANG_NOT_SUPPORTED
            if (result < 0) tts?.setLanguage(Locale("ar"))
        }
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(ticker)
        tts?.shutdown()
        recognizer?.destroy()
        super.onDestroy()
    }

    // ---------- small helpers ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun goldGradient() = GradientDrawable(
        GradientDrawable.Orientation.TL_BR, intArrayOf(GOLD2, GOLD, Color.rgb(184, 148, 40))
    )

    private fun cardBg(stroke: Boolean = true) = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(CARD_SOFT, CARD)
    ).apply {
        cornerRadius = dp(22).toFloat()
        if (stroke) setStroke(dp(1), GOLD_DIM)
    }

    private fun goldBtn(text: String, filled: Boolean = true) = Button(this).apply {
        this.text = text
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        isAllCaps = false
        setTextColor(if (filled) Color.rgb(16, 14, 8) else GOLD2)
        background = if (filled) goldGradient() else GradientDrawable().apply {
            cornerRadius = dp(30).toFloat()
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), GOLD)
        }
        setPadding(dp(20), dp(12), dp(20), dp(12))
        stateListAnimator = null
    }

    private fun title(t: String, size: Float = 25f) = TextView(this).apply {
        text = t; textSize = size; setTextColor(GOLD2)
        typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
    }

    private fun body(t: String, size: Float = 16f, color: Int = Color.WHITE) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); gravity = Gravity.CENTER
        setLineSpacing(dp(3).toFloat(), 1.3f)
    }

    private fun img(res: Int, h: Int) = ImageView(this).apply {
        setImageResource(res); scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams = LinearLayout.LayoutParams(-1, dp(h))
    }

    private fun scroll(child: View) = ScrollView(this).apply {
        isFillViewport = true
        addView(child)
    }

    private fun page() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(18), dp(20), dp(26))
    }

    private fun spacer(h: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(-1, dp(h))
    }

    // ---------- header + nav ----------
    private fun header(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(12))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(20, 20, 25), Color.rgb(12, 12, 15)))
        }
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.negm_emblem)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1), GOLD)
            }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        col.addView(TextView(this).apply {
            text = "NEGM ✦ أحمد فريد"
            textSize = 19f
            setTextColor(GOLD2)
            typeface = Typeface.DEFAULT_BOLD
        })
        col.addView(TextView(this).apply {
            text = "Architecture Engineer"
            textSize = 12f
            setTextColor(MUTED)
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(col)
        return row
    }

    private fun buildNav(active: Int) {
        navActive = active
        navRow.removeAllViews()
        val items = listOf("⌂\nالرئيسية", "💬\nشات", "🎙\nمكالمة", "✦\nأعمالي")
        items.forEachIndexed { i, label ->
            navRow.addView(Button(this).apply {
                text = label
                textSize = 12.5f
                isAllCaps = false
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (i == active) Color.rgb(16, 14, 8) else MUTED)
                background = if (i == active) goldGradient() else GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(Color.TRANSPARENT)
                }
                setOnClickListener {
                    buildNav(i)
                    when (i) { 0 -> showHome(); 1 -> showChat(); 2 -> showCall(); else -> showWorks() }
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(62), 1f).apply {
                    setMargins(dp(4), 0, dp(4), 0)
                }
            })
        }
    }

    // ---------- home ----------
    private fun showHome() {
        val p = page()
        p.addView(ImageView(this).apply {
            setImageResource(R.drawable.negm_logo_main)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = cardBg()
            layoutParams = LinearLayout.LayoutParams(-1, dp(290)).apply { setMargins(0, 0, 0, dp(4)) }
        })
        p.addView(spacer(18))
        p.addView(title("معاك يا باشمهندس ✦"))
        p.addView(spacer(10))
        p.addView(body("مساعدك الشخصي NEGM\nقول «يا نجم» من برا التطبيق، أو كلّمني شات ومكالمة صوتية من هنا.", 15.5f, MUTED))
        p.addView(spacer(20))

        statusView = body("", 15f, GOLD2).apply {
            background = cardBg()
            setPadding(dp(16), dp(16), dp(16), dp(16))
            gravity = Gravity.START
        }
        p.addView(statusView)
        p.addView(spacer(18))

        p.addView(goldBtn("تشغيل الاستماع في الخلفية").apply {
            setOnClickListener { requestPermissionsAndStart() }
        })
        p.addView(spacer(10))
        p.addView(goldBtn("إيقاف الاستماع", false).apply {
            setOnClickListener {
                getSharedPreferences("negm", MODE_PRIVATE).edit()
                    .putBoolean("wake_running", false).apply()
                WakeWordService.setPaused(true)
                stopService(Intent(this@MainActivity, WakeWordService::class.java))
                Toast.makeText(this@MainActivity, "تم إيقاف الاستماع", Toast.LENGTH_SHORT).show()
            }
        })
        p.addView(spacer(10))
        p.addView(goldBtn("تشخيص الصوت", false).apply {
            setOnClickListener { diagnose() }
        })
        p.addView(spacer(10))
        p.addView(goldBtn("السماح بالعمل بدون تقييد البطارية", false).apply {
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")))
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        })
        p.addView(spacer(16))
        p.addView(body("نصيحة: خلّي التطبيق مستثنى من توفير البطارية، وإلا أندرويد هيقفل الاستماع لوحده.", 13f, MUTED))

        content.removeAllViews(); content.addView(scroll(p)); refreshStatus()
    }

    private fun refreshStatus() {
        val prefs = getSharedPreferences("negm", MODE_PRIVATE)
        val running = prefs.getBoolean("wake_running", false)
        val state = prefs.getString("state", "مش شغال") ?: "مش شغال"
        val heard = prefs.getString("heard", "—") ?: "—"
        statusView?.text = (if (running) "● " else "○ ") + "الحالة: " + state +
            "\nآخر كلام سمعه: " + heard
        statusView?.setTextColor(if (running) GOLD2 else MUTED)
    }

    // ---------- diagnostics ----------
    private fun hasPackage(pkg: String): Boolean = try {
        packageManager.getPackageInfo(pkg, 0); true
    } catch (e: Exception) { false }

    private fun diagnose() {
        val mic = if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) "متاح ✓" else "مش متاح ✗"
        val rec = if (SpeechRecognizer.isRecognitionAvailable(this)) "متاح ✓" else "مش متاح ✗"
        val google = if (hasPackage("com.google.android.googlequicksearchbox")) "موجود ✓" else "مش موجود ✗"
        val ttsOk = if (tts != null) "متاح ✓" else "مش متاح ✗"
        val engines = try {
            // Recognition engines are services (RecognitionService), not
            // activities: querying ACTION_RECOGNIZE_SPEECH as a service
            // always came back empty.
            packageManager.queryIntentServices(
                Intent(RecognitionService.SERVICE_INTERFACE), 0
            ).joinToString(", ") { it.serviceInfo.packageName }.ifEmpty { "مفيش" }
        } catch (e: Exception) { "مش عارف" }
        val msg = "إذن المايك: " + mic +
            "\nمحرك التعرف: " + rec +
            "\nتطبيق جوجل: " + google +
            "\nالصوت (TTS): " + ttsOk +
            "\nمحركات الصوت على الموبايل: " + engines
        try {
            Dialog(this).apply {
                val box = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(22), dp(22), dp(22), dp(22))
                    setBackgroundColor(CARD)
                }
                box.addView(body("تشخيص الصوت", 18f, GOLD2))
                box.addView(spacer(12))
                box.addView(body(msg, 14f, Color.WHITE).apply { gravity = Gravity.START })
                box.addView(spacer(14))
                box.addView(goldBtn("تمام").apply { setOnClickListener { dismiss() } })
                setContentView(box)
                show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    // ---------- chat ----------
    private fun showChat() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        chatBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        chatScroll = ScrollView(this).apply { addView(chatBox) }
        root.addView(chatScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        listOf("السي في", "البوت", "الموقع", "مين أحمد؟").forEach { q ->
            chips.addView(Button(this).apply {
                text = q; textSize = 13f; isAllCaps = false
                setTextColor(GOLD2)
                background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat(); setStroke(dp(1), GOLD_DIM); setColor(CARD)
                }
                setPadding(dp(14), dp(6), dp(14), dp(6))
                setOnClickListener { addBubble(q, true); replyTo(q) }
                layoutParams = LinearLayout.LayoutParams(-2, dp(40)).apply { setMargins(dp(4), 0, dp(4), 0) }
            })
        }
        val chipsScroll = HorizontalScrollView(this).apply { addView(chips) }
        root.addView(chipsScroll)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(12))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(16, 16, 19), Color.rgb(12, 12, 15)))
        }
        val input = EditText(this).apply {
            hint = "اكتب رسالتك…"
            setHintTextColor(MUTED)
            setTextColor(Color.WHITE)
            background = cardBg()
            setPadding(dp(18), dp(12), dp(18), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(8), 0) }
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
            this.text = text
            textSize = 15.5f
            setLineSpacing(dp(3).toFloat(), 1.3f)
            setTextColor(if (mine) Color.rgb(16, 14, 8) else Color.WHITE)
            background = if (mine) goldGradient() else cardBg()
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
        val t = text.lowercase(Locale.ROOT)
        return when {
            t.contains("سلام") || t.contains("اهلا") || t.contains("أهلا") || t.contains("هاي") || t.contains("ازيك") ->
                "أهلاً بيك يا باشمهندس ✦ معاك NEGM، تؤمر بإيه؟"
            t.contains("وقت") || t.contains("ساعه") || t.contains("ساعة") -> "الساعة دلوقتي " + timeNow()
            t.contains("تاريخ") || t.contains("يوم") -> "النهارده " + dateNow()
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
            t.contains("شكرا") || t.contains("تسلم") -> "العفو يا باشمهندس ✦ تحت أمرك في أي وقت."
            else -> "وصلتني رسالتك يا باشمهندس ✦ دي نسخة أولى من الشات، وقريب هرد عليك بذكاء كامل."
        }
    }

    private fun timeNow(): String {
        val c = Calendar.getInstance()
        val h = c.get(Calendar.HOUR_OF_DAY)
        val m = c.get(Calendar.MINUTE)
        val suffix = if (h < 12) "صباحًا" else "مساءً"
        val h12 = when { h == 0 -> 12; h > 12 -> h - 12; else -> h }
        return "$h12:${String.format(Locale.US, "%02d", m)} $suffix"
    }

    private fun dateNow(): String {
        val c = Calendar.getInstance()
        val days = arrayOf("الأحد", "الاتنين", "التلات", "الأربع", "الخميس", "الجمعة", "السبت")
        val months = arrayOf("يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو", "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر")
        return days[c.get(Calendar.DAY_OF_WEEK) - 1] + " " + c.get(Calendar.DAY_OF_MONTH) + " " + months[c.get(Calendar.MONTH)]
    }

    private fun replyTo(text: String) {
        uiHandler.postDelayed({ addBubble(brain(text), false) }, 420)
    }

    // ---------- voice call ----------
    private fun showCall() {
        val p = page().apply { gravity = Gravity.CENTER_HORIZONTAL }
        p.addView(spacer(12))
        p.addView(ImageView(this).apply {
            setImageResource(R.drawable.negm_emblem)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), GOLD) }
            layoutParams = LinearLayout.LayoutParams(dp(200), dp(200)).apply { gravity = Gravity.CENTER }
        })
        p.addView(spacer(20))
        p.addView(title("مكالمة صوتية مع NEGM"))
        p.addView(spacer(10))
        callStatus = body("دوس على المايك واتكلم، هرد عليك صوت.", 15.5f, MUTED).apply {
            background = cardBg(); setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        p.addView(callStatus)
        p.addView(spacer(26))
        p.addView(Button(this).apply {
            text = "🎙"; textSize = 42f
            setTextColor(Color.rgb(16, 14, 8))
            background = goldGradient().apply { shape = GradientDrawable.OVAL }
            layoutParams = LinearLayout.LayoutParams(dp(120), dp(120)).apply { gravity = Gravity.CENTER }
            stateListAnimator = null
            setOnClickListener { startListening() }
        })
        p.addView(spacer(14))
        micLabel = body("اضغط للتحدث", 14f, MUTED)
        p.addView(micLabel)
        p.addView(spacer(24))
        p.addView(goldBtn("تشغيل النداء من برا «يا نجم»", false).apply {
            setOnClickListener { requestPermissionsAndStart() }
        })
        content.removeAllViews(); content.addView(scroll(p))
    }

    private fun speak(text: String) {
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "negm")
    }

    private fun startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 9); return
        }
        // Let the background service release the microphone first.
        WakeWordService.setPaused(true)
        // Use the phone's own voice input screen: it works on every Android phone
        // that has the Google app, and it never fights the background service.
        try {
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "اتكلم يا باشمهندس…")
            }
            callStatus?.text = "اتكلم دلوقتي…"
            micLabel?.text = "بسمعك…"
            suppressResumeOnce = true
            startActivityForResult(i, 11)
        } catch (e: Exception) {
            suppressResumeOnce = false
            callStatus?.text = "مفيش محرك صوت على الموبايل. نزّل تطبيق Google من المتجر."
            micLabel?.text = "اضغط للتحدث"
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 11) return
        micLabel?.text = "اضغط للتحدث"
        if (resultCode != RESULT_OK) { callStatus?.text = "ما سمعتش حاجة. دوس تاني."; return }
        val heard = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
        if (heard.isEmpty()) { callStatus?.text = "ما سمعتكش كويس، دوس وحاول تاني."; return }
        val reply = brain(heard)
        callStatus?.text = "قلت: $heard\n\n$reply"
        speak(reply)
    }

    // ---------- works ----------
    private fun showWorks() {
        val p = page()
        p.addView(ImageView(this).apply {
            setImageResource(R.drawable.negm_logo_main)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = cardBg()
            layoutParams = LinearLayout.LayoutParams(-1, dp(240))
        })
        p.addView(spacer(16))
        p.addView(title("أعمالي ✦"))
        p.addView(spacer(10))
        p.addView(body(
            "أحمد فريد — NEGM\nطالب هندسة العمارة، جامعة الأزهر\nليدر الدفعة • باني بوت NEGM ARCHIVE\nوموقع قسم العمارة التجريبي وموقعه الشخصي",
            15.5f, MUTED
        ).apply { background = cardBg(); setPadding(dp(16), dp(16), dp(16), dp(16)) })
        p.addView(spacer(18))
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
        p.addView(spacer(24))
        p.addView(title("معرض اللوحات", 21f))
        p.addView(spacer(14))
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
                        layoutParams = LinearLayout.LayoutParams(0, dp(180), 1f).apply {
                            setMargins(dp(5), dp(5), dp(5), dp(5))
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

    // ---------- permissions ----------
    private fun requestPermissionsAndStart() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.POST_NOTIFICATIONS
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { requestPermissions(missing.toTypedArray(), 7); return }
        startWakeService()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        // Denying notifications must not block listening: only the mic
        // permission is essential.
        val micGranted = perms.indices.any {
            perms[it] == Manifest.permission.RECORD_AUDIO &&
                it < results.size && results[it] == PackageManager.PERMISSION_GRANTED
        }
        when {
            code == 7 && micGranted -> startWakeService()
            code == 9 && micGranted -> startListening()
            !micGranted -> Toast.makeText(this, "لازم صلاحية المايك عشان يسمعك", Toast.LENGTH_LONG).show()
        }
    }

    private fun startWakeService() {
        // Stay paused while the app is in front (the in-app mic owns the
        // microphone); onPause resumes background listening on leaving.
        WakeWordService.setPaused(true)
        getSharedPreferences("negm", MODE_PRIVATE).edit().putBoolean("wake_running", true).apply()
        val intent = Intent(this, WakeWordService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            Toast.makeText(this, "اتفعّل الاستماع — هيشتغل أول ما تخرج من التطبيق", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            getSharedPreferences("negm", MODE_PRIVATE).edit().putBoolean("wake_running", false).apply()
            Toast.makeText(this, "مش قادر يبدأ الاستماع في الخلفية", Toast.LENGTH_LONG).show()
        }
    }
}
