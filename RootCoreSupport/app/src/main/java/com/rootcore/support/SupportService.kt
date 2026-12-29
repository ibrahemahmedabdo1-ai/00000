package com.rootcore.support

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.*
import android.provider.OpenableColumns
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

class SupportService : Service() {
    companion object {
        @Volatile var instance: SupportService? = null
        @Volatile var status = "لا توجد جلسة"
        private const val MAX_FILE = 8 * 1024 * 1024
    }
    @Volatile var joined = false
    @Volatile private var stopped = false
    private var ws: WebSocket? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val worker = HandlerThread("capture").apply { start() }
    private val bg by lazy { Handler(worker.looper) }
    private var lastSent = 0L
    private var lastFrame: ByteString? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == "STOP") { stop("أوقفها صاحب الجهاز من الإشعار"); return START_NOT_STICKY }
        if (i == null || instance != null) return START_NOT_STICKY
        instance = this
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("s", "جلسة الدعم", NotificationManager.IMPORTANCE_DEFAULT))
        status = "جارٍ الاتصال..."
        val n = notification(status)
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, n)
        try { capture(i); connect(i.getStringExtra("url")!!) }
        catch (e: Exception) { stop("تعذر البدء: ${e.message}") }
        return START_NOT_STICKY
    }

    private fun notification(text: String): Notification {
        val stop = PendingIntent.getService(this, 1,
            Intent(this, SupportService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "s")
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentTitle("RootCore Support: مشاركة الشاشة مفعلة")
            .setContentText(text).setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "إيقاف الجلسة", stop).build())
            .build()
    }

    private fun show(text: String) {
        if (stopped) return
        status = text
        SessionLog.add(this, text)
        getSystemService(NotificationManager::class.java).notify(1, notification(text))
    }

    private fun connect(url: String) {
        val client = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()
        ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: Response) { w.send("""{"type":"host"}""") }
            override fun onMessage(w: WebSocket, text: String) {
                val m = JSONObject(text)
                when (m.optString("type")) {
                    "code" -> show("رمز الاقتران: ${m.getString("code")} (صالح 5 دقائق)")
                    "joined" -> {
                        joined = true
                        show("الفني متصل ويشاهد الشاشة")
                        bg.post { lastFrame?.let { w.send(it) } }
                    }
                }
            }
            override fun onClosing(w: WebSocket, c: Int, reason: String) = stop("أُغلقت الجلسة: $reason")
            override fun onFailure(w: WebSocket, t: Throwable, r: Response?) = stop("انقطع الاتصال: ${t.message}")
        })
    }

    private fun capture(i: Intent) {
        @Suppress("DEPRECATION") val data = i.getParcelableExtra<Intent>("data")!!
        val p = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(i.getIntExtra("code", 0), data)!!
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = stop("أوقف النظام مشاركة الشاشة")
        }, bg)
        val m = resources.displayMetrics
        val w = 720
        val h = w * m.heightPixels / m.widthPixels
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = r
        r.setOnImageAvailableListener({ src ->
            val img = src.acquireLatestImage() ?: return@setOnImageAvailableListener
            img.use {
                val now = SystemClock.elapsedRealtime()
                if (now - lastSent < 250) return@use
                lastSent = now
                val plane = it.planes[0]
                val full = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, h, Bitmap.Config.ARGB_8888)
                full.copyPixelsFromBuffer(plane.buffer)
                val out = ByteArrayOutputStream().apply { write(1) }
                Bitmap.createBitmap(full, 0, 0, w, h).compress(Bitmap.CompressFormat.JPEG, 55, out)
                val frame = out.toByteArray().toByteString()
                lastFrame = frame
                ws?.let { s -> if (joined && s.queueSize() < 1_000_000) s.send(frame) }
            }
        }, bg)
        display = p.createVirtualDisplay("support", w, h, m.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, bg)
        SessionLog.add(this, "بدأت جلسة بموافقة المستخدم")
    }

    /** Sends only a file the user chose in the system picker. */
    fun sendFile(uri: Uri) {
        bg.post {
            try {
                if (stopped || !joined) return@post
                val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "file"
                val out = ByteArrayOutputStream()
                contentResolver.openInputStream(uri)!!.use { input ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        require(out.size() <= MAX_FILE) { "الملف أكبر من 8MB" }
                    }
                }
                val nb = name.take(100).toByteArray()
                val msg = byteArrayOf(2, (nb.size shr 8).toByte(), nb.size.toByte()) + nb + out.toByteArray()
                val s = ws ?: return@post
                val ok = s.queueSize() + msg.size < 15_000_000 && s.send(msg.toByteString())
                SessionLog.add(this, (if (ok) "أُضيف للإرسال: " else "تعذر إرسال: ") + name)
            } catch (e: Exception) { SessionLog.add(this, "خطأ في الملف: ${e.message}") }
        }
    }

    @Synchronized fun stop(reason: String) {
        if (stopped) return
        stopped = true
        joined = false
        SessionLog.add(this, "انتهت الجلسة: $reason")
        status = "لا توجد جلسة ($reason)"
        ws?.cancel()
        display?.release()
        projection?.stop()
        reader?.setOnImageAvailableListener(null, null)
        worker.quitSafely()
        instance = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { stop("أُغلقت الخدمة"); super.onDestroy() }
}
