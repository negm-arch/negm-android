package com.negm.assistant

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48); setBackgroundColor(Color.rgb(18, 18, 20))
        }
        root.addView(TextView(this).apply {
            text = "NEGM ✦\nأحمد فريد"; textSize = 34f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(212, 175, 55))
        })
        root.addView(TextView(this).apply {
            text = "قول «يا نجم» والتطبيق شغال في الخلفية\nهيرد: معاك يا باشمهندس"
            textSize = 17f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            setPadding(0, 32, 0, 32)
        })
        root.addView(Button(this).apply {
            text = "تشغيل الاستماع في الخلفية"
            setOnClickListener { requestPermissionsAndStart() }
        })
        root.addView(Button(this).apply {
            text = "إيقاف الاستماع"
            setOnClickListener { stopService(Intent(this@MainActivity, WakeWordService::class.java)) }
        })
        root.addView(Button(this).apply {
            text = "السماح بالعمل بدون تقييد البطارية"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")))
            }
        })
        setContentView(root)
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
        if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) startWakeService()
        else Toast.makeText(this, "لازم صلاحية المايك عشان يسمعك", Toast.LENGTH_LONG).show()
    }

    private fun startWakeService() {
        val intent = Intent(this, WakeWordService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        Toast.makeText(this, "NEGM بيسمع… قول يا نجم", Toast.LENGTH_SHORT).show()
    }
}
