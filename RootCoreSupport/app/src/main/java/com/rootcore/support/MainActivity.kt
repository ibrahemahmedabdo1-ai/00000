package com.rootcore.support

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.*
import android.widget.*

class MainActivity : Activity() {
    private lateinit var url: EditText
    private lateinit var status: TextView
    private lateinit var log: TextView
    private val ui = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            status.text = SupportService.status
            log.text = SessionLog.read(this@MainActivity)
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setPadding(32, 32, 32, 32)
        }
        url = EditText(this).apply {
            hint = "wss://your-relay.example.com"
            setText(getPreferences(MODE_PRIVATE).getString("url", ""))
        }
        status = TextView(this).apply { textSize = 22f }
        log = TextView(this).apply { setTextIsSelectable(true) }
        root.addView(url)
        root.addView(status)
        fun button(t: String, action: () -> Unit) =
            root.addView(Button(this).apply { text = t; setOnClickListener { action() } })
        button("بدء جلسة دعم") { start() }
        button("اختيار ملفات وإرسالها") { pick() }
        button("إيقاف الجلسة فورًا") { SupportService.instance?.stop("أوقفها صاحب الجهاز") }
        root.addView(ScrollView(this).apply { addView(log) })
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    override fun onResume() { super.onResume(); ui.post(refresh) }
    override fun onPause() { ui.removeCallbacks(refresh); super.onPause() }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun start() {
        if (SupportService.instance != null) return toast("توجد جلسة نشطة")
        val address = url.text.toString().trim()
        if (!address.startsWith("wss://") || Uri.parse(address).host.isNullOrEmpty())
            return toast("أدخل عنوان wss:// صحيحًا")
        if (!getSystemService(NotificationManager::class.java).areNotificationsEnabled())
            return toast("فعّل الإشعارات أولًا، فلا جلسة بدون إشعار ظاهر")
        getPreferences(MODE_PRIVATE).edit().putString("url", address).apply()
        val mpm = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mpm.createScreenCaptureIntent(), 2)
    }

    private fun pick() {
        if (SupportService.instance?.joined != true) return toast("لا يوجد فني متصل")
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }, 3)
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (res != RESULT_OK || data == null) {
            if (req == 2) SessionLog.add(this, "رفض المستخدم مشاركة الشاشة")
            return
        }
        if (req == 2) startForegroundService(Intent(this, SupportService::class.java)
            .putExtra("code", res).putExtra("data", data)
            .putExtra("url", url.text.toString().trim()))
        if (req == 3) {
            val clip = data.clipData
            val uris = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri }
                       else listOfNotNull(data.data)
            uris.forEach { SupportService.instance?.sendFile(it) }
        }
    }
}
